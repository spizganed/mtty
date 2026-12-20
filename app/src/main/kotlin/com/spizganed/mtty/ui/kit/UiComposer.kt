package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.animation.core.animateFloat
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The composer of [UiChat]: attachment chips, slash-command autocomplete, and the message box with `+`, model pill,
 * voice dictation / voice mode, and send / stop.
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
    onVoiceMode: () -> Unit,
    onSent: () -> Unit,
    /** Runs before a send with the text and the files; it calls `send` to go on (the cold-cache warning of [UiChat] can hold it). */
    beforeSend: (text: String, files: List<String>, send: () -> Unit) -> Unit = { _, _, send -> send() },
) {
    var draft by state::draft
    val attachments = state.attachments
    val context = androidx.compose.ui.platform.LocalContext.current
    // The slash hints and the models come from SessionLinkEffects (the window asks on connect; the link keeps a request while it is down).
    // Uploads and taken-back messages reach the draft through SessionInputEffects (one collector for each window).
    // The picker takes many files: each becomes an attachment chip. mttyd pastes an image as an image.
    val pick = rememberAttachPicker(mttyd)
    // Voice input (Settings, Appearance): a microphone button in the box. Dictation with no dialog: the words go into the box while
    // the user speaks, after the text already there.
    val voiceOn = rememberPref(remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }, LaunchPrefs.VOICE) { it.getBoolean(LaunchPrefs.VOICE, true) }
    val listening by dictation.listening.collectAsState()
    val voiceLevel by dictation.level.collectAsState()
    fun listen() {
        val before = draft
        dictation.start({ text, _ -> draft = if (before.isBlank()) text else "$before $text" }) {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    var micFor by remember { mutableStateOf("dictation") }
    val askMic = rememberPermissionAsk(android.Manifest.permission.RECORD_AUDIO) { ok ->
        if (ok) { if (micFor == "voice") onVoiceMode() else listen() } else android.widget.Toast.makeText(context, "Voice input needs the microphone permission.", android.widget.Toast.LENGTH_SHORT).show()
    }
    // The model and the effort of the chat, first in the row: a tap opens the sheet on the model. The pill is icon first
    // (ModelAgentPill): the agent mark, the short name and the effort mark. No level set: no mark.
    val modelLabel = session?.window?.takeIf { it != "shell" }?.let { w -> usage?.model?.let(::modelName) ?: agentName(w) }
    Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        // Attachments: one chip each; the cross removes it.
        UiReveal(attachments.isNotEmpty()) { UiAttachmentChips(attachments.toList(), mttyd, onOpenImage) { attachments.remove(it) } }
        // Slash commands: the list narrows as you type.
        val matching = if (draft.startsWith("/") && ' ' !in draft) commands.filter { it.name.startsWith(draft.drop(1), true) }.take(14) else emptyList()
        AnimatedVisibility(matching.isNotEmpty(), enter = fadeIn(UiMotion.fade()), exit = fadeOut(UiMotion.fade())) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                matching.forEach { c ->
                    Column(
                        Modifier.pressScale(UiMotion.PRESS_PILL).clip(Corners.pill).background(p.label.copy(alpha = 0.12f)).clickable { draft = "/${c.name} " }.padding(horizontal = UiTokens.gap, vertical = 6.dp),
                    ) {
                        Text("/${c.name}", style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                        if (c.description.isNotBlank()) Text(c.description, style = UiTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                    }
                }
            }
        }
        // The message box, after the Claude app: one glass card, always two rows: the field on top, and a row under it with +, the
        // model pill (model, effort, permission mode) and the buttons.
        val busy = working != null || session?.busy == true
        val sendShown = draft.isNotBlank() || attachments.isNotEmpty() || busy
        val waveShown = voiceOn && !sendShown && session?.ready == true
        val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.groupRadius)).padding(4.dp)) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    .clickable(remember { MutableInteractionSource() }, null) { focusRequester.requestFocus() }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (draft.isEmpty()) Text(if (session?.external == true) OUTSIDE_LABEL else "Message...", style = UiTokens.body, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    draft, { draft = it },
                    Modifier.fillMaxWidth().focusRequester(focusRequester).semantics { contentDescription = "Message" },
                    textStyle = UiTokens.body.copy(color = p.label), cursorBrush = SolidColor(p.accent), maxLines = 6,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            var attachSpin by remember { mutableStateOf(0) }
            val reduced = Motion.reduced()
            val attachAngle = androidx.compose.animation.core.animateFloatAsState(if (reduced) 0f else attachSpin * 90f, UiMotion.settle(), label = "attachTurn")
            Box(
                Modifier.pressScale().size(BOX_BUTTON).clip(CircleShape).clickable(role = Role.Button) { attachSpin++; pick() }.semantics { contentDescription = "Attach a file" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Add, null, Modifier.size(22.dp).graphicsLayer { rotationZ = attachAngle.value }, tint = p.secondary) }
            // The model pill: the model, the effort, then the permission mode in a colour (bypass red).
            // The rest of the row: the pill sits at its start, so a long model name ends in "…" only when the row is full.
            Box(Modifier.weight(1f)) { androidx.compose.animation.AnimatedVisibility(
                modelLabel != null,
                enter = fadeIn(UiMotion.fade()) + scaleIn(UiMotion.settle(), initialScale = 0.9f), exit = fadeOut(UiMotion.fade()),
            ) {
                val modeName = session?.mode?.let { m -> PERMISSION_MODES.firstOrNull { it.first == m }?.second }
                val modeInk = if (session?.mode == "bypassPermissions") MaterialTheme.colorScheme.error else p.accentText
                ModelAgentPill(
                    harness = session?.window, name = modelLabel.orEmpty(), effort = usage?.effort,
                    label = "Change agent, model or effort", maxWidth = Dp.Infinity,
                    suffix = modeName?.let { androidx.compose.ui.text.AnnotatedString(it, androidx.compose.ui.text.SpanStyle(color = modeInk)) },
                    onClick = onOpenModel,
                )
            } }
            if (voiceOn) Box(
                Modifier.pressScale().size(BOX_BUTTON).clip(CircleShape).clickable(role = Role.Button, enabled = session?.ready == true) {
                    when {
                        listening -> dictation.stop()
                        !dictation.available -> android.widget.Toast.makeText(context, "No speech service on this phone", android.widget.Toast.LENGTH_SHORT).show()
                        androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> listen()
                        else -> { micFor = "dictation"; askMic() }
                    }
                }.semantics { contentDescription = if (listening) "Stop listening" else "Speak a message" },
                contentAlignment = Alignment.Center,
            ) {
                // While it listens: an accent disc behind the mic that grows with the voice.
                val pulse by androidx.compose.animation.core.animateFloatAsState(if (listening) 0.7f + 0.5f * voiceLevel else 0f, UiMotion.fade(), label = "voice")
                if (listening) Box(Modifier.size(BOX_BUTTON).graphicsLayer { scaleX = pulse; scaleY = pulse; alpha = if (pulse > 0f) 1f else 0f }.clip(CircleShape).background(p.accent.copy(alpha = 0.25f)))
                Icon(Icons.Rounded.Mic, null, Modifier.size(20.dp), tint = if (listening) p.accent else p.secondary)
            }
            // Voice mode, as the Claude app has it: the wave button sits where Send is while the box is empty.
            AnimatedVisibility(
                waveShown,
                enter = scaleIn(UiMotion.settle(), initialScale = 0.6f) + fadeIn(UiMotion.fade()) + androidx.compose.animation.expandHorizontally(UiMotion.settle()),
                exit = scaleOut(UiMotion.fade(), targetScale = 0.6f) + fadeOut(UiMotion.fade()) + androidx.compose.animation.shrinkHorizontally(UiMotion.settle()),
            ) {
                Box(
                    Modifier.padding(1.dp).pressScale().size(36.dp).uiButtonSurface(CircleShape, accent = true)
                        .clickable(role = Role.Button) {
                            when {
                                !dictation.available -> android.widget.Toast.makeText(context, "No speech service on this phone", android.widget.Toast.LENGTH_SHORT).show()
                                androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> onVoiceMode()
                                else -> { micFor = "voice"; askMic() }
                            }
                        }.semantics { contentDescription = "Voice mode" },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.GraphicEq, null, Modifier.size(20.dp), tint = p.accentText) }
            }
            AnimatedVisibility(
                sendShown,
                enter = scaleIn(UiMotion.settle(), initialScale = 0.6f) + fadeIn(UiMotion.fade()) + androidx.compose.animation.expandHorizontally(UiMotion.settle()),
                exit = scaleOut(UiMotion.fade(), targetScale = 0.6f) + fadeOut(UiMotion.fade()) + androidx.compose.animation.shrinkHorizontally(UiMotion.settle()),
            ) {
                // While the agent works and the box is empty the button stops the turn (a square); with text it sends.
                val stop = draft.isBlank() && attachments.isEmpty() && busy
                Box(
                    // Send is the accent (act now); Stop is red (it ends the turn). Both use the unified glass button surface.
                    Modifier.padding(1.dp).pressScale().size(36.dp).uiButtonSurface(CircleShape, accent = true, tint = if (stop) MaterialTheme.colorScheme.error else null)
                        .clickable(role = Role.Button) {
                            if (stop) mttyd.send("stop") else {
                                // A message for a working agent waits in the queue; otherwise the bubble shows at once, with its
                                // pictures in it (the user asked): the image items of the transcript take their place later.
                                beforeSend(draft.trim(), attachments.toList()) {
                                    val shown = (listOf(draft.trim()) + attachments.filterNot { GLASS_IMAGE.containsMatchIn(it) }.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
                                    onSent()
                                    mttyd.sendMessage(draft.trim(), attachments.toList(), shown, attachments.filter { GLASS_IMAGE.containsMatchIn(it) })
                                    draft = ""; attachments.clear()
                                }
                            }
                        }.semantics { contentDescription = if (stop) "Stop" else "Send" },
                    contentAlignment = Alignment.Center,
                ) {
                    val stopPulse = if (stop && !Motion.reduced()) {
                        androidx.compose.animation.core.rememberInfiniteTransition(label = "stopPulse").animateFloat(
                            0.86f, 1.0f,
                            androidx.compose.animation.core.infiniteRepeatable(
                                androidx.compose.animation.core.tween(650),
                                androidx.compose.animation.core.RepeatMode.Reverse,
                            ),
                            label = "stopScale",
                        )
                    } else null
                    androidx.compose.animation.Crossfade(stop, animationSpec = UiMotion.fade(), label = "sendStop") { isStop ->
                        if (isStop) Icon(Icons.Rounded.Stop, null, Modifier.size(20.dp).graphicsLayer { val s = stopPulse?.value ?: 1f; scaleX = s; scaleY = s }, tint = MaterialTheme.colorScheme.error)
                        else Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(20.dp), tint = p.accentText)
                    }
                }
            }
            }
        }
    }
}

/**
 * The file picker of a message box. It takes many files; each goes to mttyd as `upload` (tagged [to]) and comes back as
 * `uploaded` with its path. mttyd pastes an image as an image. [onPending] counts the files on their way: +n at the pick,
 * -1 for a file that could not be read. The `uploaded` reply ends the rest.
 */
@Composable
internal fun rememberAttachPicker(mttyd: Mttyd, to: String? = null, onPending: (Int) -> Unit = {}): () -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pending by androidx.compose.runtime.rememberUpdatedState(onPending)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        pending(uris.size)
        // Uploads run off the main thread. Images <= 20 MB are optimized first; all other files stream directly up to 512 MB.
        scope.launch {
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
                        if (isImage && size in 0..UPLOAD_MAX.toLong()) {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(UPLOAD_MAX + 1) }
                            if (bytes == null || bytes.size > UPLOAD_MAX) false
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
                    android.widget.Toast.makeText(context, "The file could not be attached (512 MB at most).", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    return remember(launcher) { { launcher.launch(arrayOf("*/*")) } }
}

/** The chips of the files attached to a message box: an image as a thumbnail, another file as a pill. The X removes it. */
@Composable
internal fun UiAttachmentChips(paths: List<String>, mttyd: Mttyd, onOpenImage: ((String) -> Unit)?, onRemove: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        paths.forEach { path ->
            if (GLASS_IMAGE.containsMatchIn(path)) { UiAttachedImage(path, mttyd, onOpenImage?.let { open -> { open(path) } }) { onRemove(path) }; return@forEach }
            // mttyd adds 6 hex digits before the name so uploads do not collide. The user sees the name only.
            val fileName = path.substringAfterLast('/').replace(UPLOAD_PREFIX, "")
            UiPickPill(fileName, "Remove $fileName", trailing = Icons.Rounded.Close) { onRemove(path) }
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
        Box(Modifier.size(56.dp).clip(Corners.medium).background(p.label.copy(alpha = 0.12f)).then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClickLabel = "Open the image", onClick = onOpen) else Modifier)) {
            if (pic is Pic.Ready) androidx.compose.foundation.Image(pic.bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        }
        Box(
            Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp).size(22.dp).clip(CircleShape).background(p.content)
                .clickable(role = Role.Button, onClickLabel = "Remove the image", onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Close, "Remove the image", Modifier.size(12.dp), tint = p.label) }
    }
}

/** Ours: a round button in the message box. */
private val BOX_BUTTON = 38.dp

/** Reads at most [max] bytes (readNBytes needs Android 13). */
private fun java.io.InputStream.readBounded(max: Int): ByteArray {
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
