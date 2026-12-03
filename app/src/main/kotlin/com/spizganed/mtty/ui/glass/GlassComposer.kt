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

import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
 * The composer of [GlassChat]: attachment chips, slash-command autocomplete, and the message box with `+`, model pill,
 * voice dictation / voice mode, and send / stop.
 */
@Composable
internal fun GlassComposer(
    mttyd: Mttyd,
    state: SessionScreenState,
    session: Session?,
    working: Working?,
    commands: List<Command>,
    usage: Usage?,
    models: Map<String, Models>,
    dictation: Dictation,
    p: GlassTokens.Palette,
    onOpenModel: () -> Unit,
    onOpenImage: (String) -> Unit,
    onVoiceMode: () -> Unit,
    onSent: () -> Unit,
) {
    var draft by state::draft
    val attachments = state.attachments
    val context = androidx.compose.ui.platform.LocalContext.current
    // The slash hints and the models come from SessionLinkEffects (the window asks on connect; the link keeps a request while it is down).
    // Uploads and taken-back messages reach the draft through SessionInputEffects (one collector for each window).
    // The picker takes many files: each becomes an attachment chip. mttyd pastes an image as an image.
    val pickScope = androidx.compose.runtime.rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        // The read and the Base64 run off the main thread. A file over the limit of mttyd (20 MB) is not read at all.
        pickScope.launch {
            for (uri in uris) {
                val sent = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(UPLOAD_MAX + 1) }
                        if (bytes == null || bytes.size > UPLOAD_MAX) null else optimizedAttachment(file, bytes).let { (n, b) -> n to Base64.encodeToString(b, Base64.NO_WRAP) }
                    }.getOrNull()
                }
                if (sent == null) android.widget.Toast.makeText(context, "The file could not be attached (20 MB at most).", android.widget.Toast.LENGTH_SHORT).show()
                else mttyd.send("upload", "name" to sent.first, "data" to sent.second)
            }
        }
    }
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
    // The model and the effort of the chat, first in the row: a tap opens the sheet on the model. The effort shows always
    // where the agent has efforts: "default" when none is set (the agent's own default). The level alone, with no word
    // "effort" (the user asked): "Opus 5.5 · medium".
    val effortLabel = usage?.effort
        ?: if (sessionEfforts(session?.window, session?.caps, usage?.modelId, models).isNotEmpty()) "default" else null
    val modelLabel = session?.window?.takeIf { it != "shell" }?.let { w -> listOfNotNull(usage?.model?.let(::modelName) ?: agentName(w), effortLabel).joinToString(" · ") }
    Column(verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
        // Attachments: one chip each; the cross removes it.
        GlassReveal(attachments.isNotEmpty()) { Row(Modifier.horizontalScroll(rememberScrollState()).animateContentSize(GlassMotion.settle()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            attachments.toList().forEach { path ->
                if (GLASS_IMAGE.containsMatchIn(path)) { GlassAttachedImage(path, mttyd, { onOpenImage(path) }) { attachments.remove(path) }; return@forEach }
                // mttyd adds 6 hex digits before the name so uploads do not collide. The user sees the name only.
                val fileName = path.substringAfterLast('/').replace(UPLOAD_PREFIX, "")
                GlassPickPill(fileName, "Remove $fileName", trailing = Icons.Rounded.Close) { attachments.remove(path) }
            }
        } }
        // Slash commands: the list narrows as you type.
        val matching = if (draft.startsWith("/") && ' ' !in draft) commands.filter { it.name.startsWith(draft.drop(1), true) }.take(14) else emptyList()
        AnimatedVisibility(matching.isNotEmpty(), enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                matching.forEach { c ->
                    Column(
                        Modifier.pressScale(GlassMotion.PRESS_PILL).clip(Corners.pill).background(p.label.copy(alpha = 0.12f)).clickable { draft = "/${c.name} " }.padding(horizontal = GlassTokens.gap, vertical = 6.dp),
                    ) {
                        Text("/${c.name}", style = GlassTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                        if (c.description.isNotBlank()) Text(c.description, style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                    }
                }
            }
        }
        // The message box, after the Claude app: one glass card, always two rows: the field on top, and a row under it with +, the
        // model pill (model, effort, permission mode) and the buttons.
        val busy = working != null || session?.busy == true
        val sendShown = draft.isNotBlank() || attachments.isNotEmpty() || busy
        val waveShown = voiceOn && !sendShown && session?.ready == true
        val insetBottom = BOX_BUTTON + Space.xs
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(4.dp)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = GlassTokens.gap, end = GlassTokens.gap, top = 10.dp, bottom = insetBottom), contentAlignment = Alignment.CenterStart) {
                if (draft.isEmpty()) Text(if (session?.external == true) OUTSIDE_LABEL else "Message", style = GlassTokens.body, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    draft, { draft = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Message" },
                    textStyle = GlassTokens.body.copy(color = p.label), cursorBrush = SolidColor(p.accent), maxLines = 6,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                )
            }
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(
                Modifier.pressScale().size(BOX_BUTTON).clip(CircleShape).clickable(role = Role.Button) { pick.launch(arrayOf("*/*")) }.semantics { contentDescription = "Attach a file" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Add, null, Modifier.size(24.dp), tint = p.secondary) }
            // The model pill: the model, the effort, then the permission mode in a colour (bypass red).
            // The rest of the row: the pill sits at its start, so a long model name ends in "…" only when the row is full.
            Box(Modifier.weight(1f)) { androidx.compose.animation.AnimatedVisibility(
                modelLabel != null,
                enter = fadeIn(GlassMotion.fade()) + scaleIn(GlassMotion.settle(), initialScale = 0.9f), exit = fadeOut(GlassMotion.fade()),
            ) {
                val modeName = session?.mode?.let { m -> PERMISSION_MODES.firstOrNull { it.first == m }?.second }
                val modeInk = if (session?.mode == "bypassPermissions") MaterialTheme.colorScheme.error else p.accentText
                GlassPickPill(
                    androidx.compose.ui.text.buildAnnotatedString {
                        append(modelLabel.orEmpty())
                        if (modeName != null) { append(" · "); pushStyle(androidx.compose.ui.text.SpanStyle(color = modeInk)); append(modeName); pop() }
                    },
                    "Change the model", trailing = null, maxWidth = Dp.Infinity,
                    // The mark of the model's maker (Claude, Gemini, ...); the agent badges keep brandOfHarness.
                    leading = brandOfModel(usage?.modelId ?: usage?.model.orEmpty())?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, GlassTokens.pillIcon) } },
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
                val pulse by androidx.compose.animation.core.animateFloatAsState(if (listening) 0.7f + 0.5f * voiceLevel else 0f, GlassMotion.fade(), label = "voice")
                if (pulse > 0f) Box(Modifier.size(BOX_BUTTON).graphicsLayer { scaleX = pulse; scaleY = pulse }.clip(CircleShape).background(p.accent.copy(alpha = 0.25f)))
                Icon(Icons.Rounded.Mic, null, Modifier.size(22.dp), tint = if (listening) p.accent else p.secondary)
            }
            // Voice mode, as the Claude app has it: the wave button sits where Send is while the box is empty.
            AnimatedVisibility(
                waveShown,
                enter = scaleIn(GlassMotion.settle(), initialScale = 0.6f) + fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                exit = scaleOut(GlassMotion.fade(), targetScale = 0.6f) + fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.settle()),
            ) {
                Box(
                    Modifier.padding(2.dp).pressScale().size(36.dp).clip(CircleShape).background(p.accent.copy(alpha = GlassTokens.FILL))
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
                enter = scaleIn(GlassMotion.settle(), initialScale = 0.6f) + fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandHorizontally(GlassMotion.settle()),
                exit = scaleOut(GlassMotion.fade(), targetScale = 0.6f) + fadeOut(GlassMotion.fade()) + androidx.compose.animation.shrinkHorizontally(GlassMotion.settle()),
            ) {
                // While the agent works and the box is empty the button stops the turn (a square); with text it sends.
                val stop = draft.isBlank() && attachments.isEmpty() && busy
                Box(
                    // Send is the accent (act now); Stop is red (it ends the turn). Both are a tint of their colour.
                    Modifier.padding(2.dp).pressScale().size(36.dp).clip(CircleShape).background((if (stop) MaterialTheme.colorScheme.error else p.accent).copy(alpha = GlassTokens.FILL))
                        .clickable(role = Role.Button) {
                            if (stop) mttyd.send("stop") else {
                                // A message for a working agent waits in the queue; otherwise the bubble shows at once, with its
                                // pictures in it (the user asked): the image items of the transcript take their place later.
                                val shown = (listOf(draft.trim()) + attachments.filterNot { GLASS_IMAGE.containsMatchIn(it) }.map { "@$it" }).filter { it.isNotBlank() }.joinToString(" ")
                                onSent()
                                mttyd.sendMessage(draft.trim(), attachments.toList(), shown, attachments.filter { GLASS_IMAGE.containsMatchIn(it) })
                                draft = ""; attachments.clear()
                            }
                        }.semantics { contentDescription = if (stop) "Stop" else "Send" },
                    contentAlignment = Alignment.Center,
                ) { Icon(if (stop) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward, null, Modifier.size(20.dp), tint = if (stop) MaterialTheme.colorScheme.error else p.accentText) }
            }
            }
        }
    }
}

/** An image in the composer: a small square thumbnail. A tap opens it; the X removes it. */
@Composable
private fun GlassAttachedImage(path: String, mttyd: Mttyd, onOpen: () -> Unit, onRemove: () -> Unit) {
    val p = glassPalette()
    // The picture is asked from mttyd (rememberPic): nothing else loads a draft image, so it stayed Loading (a blank square).
    val pic = rememberPic(mttyd, path)
    Box(Modifier.padding(top = 6.dp, end = 6.dp)) {
        Box(Modifier.size(56.dp).clip(Corners.medium).background(p.label.copy(alpha = 0.12f)).clickable(role = Role.Button, onClickLabel = "Open the image", onClick = onOpen)) {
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
private val BOX_BUTTON = 40.dp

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

/** The largest file that mttyd takes in one upload (`MAX_UPLOAD` in mttyd `chat/mod.rs`). */
private const val UPLOAD_MAX = 20 * 1024 * 1024

/** The prefix that mttyd puts before an uploaded file name (mttyd `chat/mod.rs`, `upload`). */
private val UPLOAD_PREFIX = Regex("^[0-9a-f]{6}-")
