package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.mutableStateListOf
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.draw.alpha
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.chrisbanes.haze.hazeSource

/**
 * The chat screen of the Glass style. Layout from the Apple guidelines (`docs/APPLE-HIG.md`): the chat is the content layer on
 * solid black and runs under the glass bars. The agent writes plain text with no bubble; the user's message is a quiet bubble;
 * a tool step is a small capsule. Glass is for the bars only: the back button, the title, the permission card and the composer.
 * The data and the Markdown renderer come from the Classic code; no layout does.
 */
@Composable
fun GlassChat(agentd: Agentd, name: String, onBack: () -> Unit, onClassic: () -> Unit = {}) {
    val p = glassPalette()
    val items by agentd.chat.collectAsState()
    val sessions by agentd.sessions.collectAsState()
    val session = sessions.firstOrNull { it.name == name }
    val working by agentd.working.collectAsState()
    val list = rememberLazyListState()
    val haze = LocalGlassHaze.current
    var draft by remember { mutableStateOf("") }
    val queued by agentd.queue.collectAsState()
    val commands by agentd.commands.collectAsState()
    val usage by agentd.usage.collectAsState()
    val models by agentd.models.collectAsState()
    var modelOpen by remember { mutableStateOf(false) }
    val attachments = remember { mutableStateListOf<String>() }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(session?.name, session?.window) {
        agentd.send("commands")
        session?.window?.let { agentd.send("models", "harness" to it) }
    }
    LaunchedEffect(agentd) { agentd.events.collect { if (it is Event.Uploaded) attachments.add(it.path) } }
    // The picker takes many files: each becomes an attachment chip. agentd pastes an image as an image.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        for (uri in uris) {
            val file = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: continue
            agentd.send("upload", "name" to file, "data" to Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
    }
    val tail = items.lastOrNull()
    val tailLength = when (tail) { is ChatItem.Reply -> tail.text.length; is ChatItem.Thinking -> tail.text.length; else -> 0 }
    LaunchedEffect(items.size, tailLength) { if (items.isNotEmpty()) list.scrollToItem(items.lastIndex) }

    Box(Modifier.fillMaxSize().background(p.content)) {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m }, list,
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = 104.dp, bottom = 168.dp),
            verticalArrangement = Arrangement.spacedBy(GlassTokens.gap),
        ) {
            items(items, key = { it.key }) { item ->
                Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())) { GlassChatItem(item, p, agentd, popped = item.id == items.lastOrNull()?.id) }
            }
        }
        // The scroll edge effect under the bars (Apple: instead of a solid color under controls).
        Box(Modifier.fillMaxWidth().height(80.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0.92f), p.content.copy(alpha = 0f)))))
        Box(Modifier.fillMaxWidth().height(110.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(p.content.copy(alpha = 0f), p.content.copy(alpha = 0.85f)))))
        // The top: back, then the title in a glass capsule. No bar background.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = GlassTokens.margin, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap),
        ) {
            GlassIconButton(Icons.Rounded.ArrowBack, "Back to the chats", onBack)
            Column(Modifier.weight(1f).glass(RoundedCornerShape(50)).clickable(role = Role.Button) { modelOpen = true }.padding(horizontal = GlassTokens.margin, vertical = 6.dp)) {
                Text((session?.title?.ifBlank { null } ?: name), style = GlassTokens.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val state = when { session?.prompt != null -> "Waiting for you"; working != null || session?.busy == true -> "Working"; else -> "Ready" }
                val pulse = if (state == "Working" && !Motion.reduced()) androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse").animateFloat(
                    1f, 0.35f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(Motion.PULSE / 2), androidx.compose.animation.core.RepeatMode.Reverse), label = "pulseValue",
                ).value else 1f
                Text(
                    listOfNotNull(state, usage?.model, usage?.effort).joinToString(" · "), Modifier.alpha(pulse),
                    style = GlassTokens.caption1, color = if (state == "Waiting for you") p.accent else p.secondary,
                )
            }
            GlassIconButton(Icons.Rounded.Terminal, "Open in the Classic session screen", onClassic)
        }
        // The bottom: the permission card (when the agent asks) over the composer. Both are glass: they are controls.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding().navigationBarsPadding()
                .padding(horizontal = GlassTokens.margin, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(GlassTokens.gap),
        ) {
            // The agent waits for something this screen has no card for (a sign-in, a dialog of Claude Code): the terminal has it.
            AnimatedVisibility(session?.waiting != null && session.prompt == null, enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This needs the terminal", style = GlassTokens.headline, color = p.label)
                    Text(session?.waiting?.message.orEmpty(), style = GlassTokens.footnote, color = p.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.accent.copy(alpha = 0.9f)).clickable(role = Role.Button, onClick = onClassic),
                        contentAlignment = Alignment.Center,
                    ) { Text("Open the terminal", style = GlassTokens.headline, color = Color.Black) }
                }
            }
            // The card keeps its last content while it slides out.
            var lastPrompt by remember { mutableStateOf<Prompt?>(null) }
            if (session?.prompt != null) lastPrompt = session.prompt
            AnimatedVisibility(
                session?.prompt != null,
                enter = slideInVertically(GlassMotion.settle()) { it / 2 } + fadeIn(GlassMotion.fade()),
                exit = slideOutVertically(GlassMotion.fade(Motion.SCREEN)) { it / 2 } + fadeOut(GlassMotion.fade()),
            ) { lastPrompt?.let { PermissionCard(it, agentd) } }
            // Messages that wait while the agent works: a tap takes one back to the box (as in Classic).
            queued.forEach { q ->
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f)).clickable(role = Role.Button) {
                        agentd.send("unqueue", "id" to q.id); draft = if (draft.isBlank()) q.text else "$draft\n${q.text}"
                    }.padding(horizontal = GlassTokens.gap, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Queued", style = GlassTokens.caption1, color = p.accent)
                    Text(q.text, style = GlassTokens.caption1, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp))
                }
            }
            // Attachments: one chip each; the cross removes it.
            if (attachments.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                attachments.toList().forEach { path ->
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.12f)).clickable { attachments.remove(path) }.padding(horizontal = GlassTokens.gap, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(path.substringAfterLast('/'), style = GlassTokens.caption1, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
                        Icon(Icons.Rounded.Close, "Remove the attachment", Modifier.size(14.dp), tint = p.secondary)
                    }
                }
            }
            // Slash commands: the list narrows as you type.
            val matching = if (draft.startsWith("/") && ' ' !in draft) commands.filter { it.name.startsWith(draft.drop(1), true) }.take(14) else emptyList()
            AnimatedVisibility(matching.isNotEmpty(), enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    matching.forEach { c ->
                        Column(
                            Modifier.clip(RoundedCornerShape(16.dp)).background(p.label.copy(alpha = 0.12f)).clickable { draft = "/${c.name} " }.padding(horizontal = GlassTokens.gap, vertical = 6.dp),
                        ) {
                            Text("/${c.name}", style = GlassTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                            if (c.description.isNotBlank()) Text(c.description, style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                        }
                    }
                }
            }
            // The suggestion of Claude Code for the next message: one tap fills the box.
            val suggestion = session?.suggestion
            AnimatedVisibility(draft.isEmpty() && !suggestion.isNullOrBlank() && !(working != null || session?.busy == true), enter = fadeIn(GlassMotion.fade()), exit = fadeOut(GlassMotion.fade())) {
                Text(
                    suggestion.orEmpty(), Modifier.clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f)).clickable { draft = suggestion.orEmpty() }.padding(horizontal = GlassTokens.margin, vertical = 8.dp),
                    style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassIconButton(Icons.Rounded.AttachFile, "Attach a file", { pick.launch(arrayOf("*/*")) }, Modifier.size(48.dp))
                Box(Modifier.weight(1f).heightIn(min = 48.dp).glass(RoundedCornerShape(24.dp)).padding(horizontal = GlassTokens.margin, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (draft.isEmpty()) Text("Message", style = GlassTokens.body, color = p.secondary)
                    BasicTextField(
                        draft, { draft = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Message" },
                        textStyle = GlassTokens.body.copy(color = p.label), cursorBrush = SolidColor(p.accent), maxLines = 6,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    )
                }
                val busy = working != null || session?.busy == true
                AnimatedVisibility(
                    draft.isNotBlank() || attachments.isNotEmpty() || busy,
                    enter = scaleIn(GlassMotion.settle(), initialScale = 0.6f) + fadeIn(GlassMotion.fade()),
                    exit = scaleOut(GlassMotion.fade(), targetScale = 0.6f) + fadeOut(GlassMotion.fade()),
                ) {
                    // While the agent works and the box is empty the button stops the turn (a square); with text it sends.
                    if (draft.isBlank() && attachments.isEmpty() && busy) GlassIconButton(Icons.Rounded.Stop, "Stop", { agentd.send("stop") }, Modifier.size(48.dp))
                    else GlassIconButton(Icons.Rounded.ArrowUpward, "Send", {
                        // As in Classic: a message for a working agent waits in the queue; otherwise the bubble shows at once.
                        var n = 0
                        val shown = (attachments.map { if (Regex("""\.(png|jpe?g|gif|webp)$""", RegexOption.IGNORE_CASE).containsMatchIn(it)) "[Image #${++n}]" else "@$it" } + draft.trim()).filter { it.isNotBlank() }.joinToString(" ")
                        if (!busy && shown.isNotBlank()) agentd.echo(shown)
                        agentd.send("send", "text" to draft.trim(), "files" to org.json.JSONArray(attachments.toList()))
                        draft = ""; attachments.clear()
                    }, Modifier.size(48.dp), prominent = true)
                }
            }
        }
        GlassSheet(modelOpen, onDismiss = { modelOpen = false }) { _ -> GlassModels(agentd, session?.window.orEmpty(), usage, models[session?.window.orEmpty()]) { modelOpen = false } }
    }
}

/** The colors of the Glass style for the current system look. */
@Composable
internal fun glassPalette() = glassPaletteOf()

@Composable
private fun GlassChatItem(item: ChatItem, p: GlassTokens.Palette, agentd: Agentd, popped: Boolean = false) {
    when (item) {
        // Mine: the accent, with dark text (contrast above 7:1). Yours: grey. The bubble is how a person sees whose turn it is.
        is ChatItem.User -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text(
                item.text, Modifier.widthIn(max = 300.dp).popIn(popped).clip20().background(p.accent.copy(alpha = 0.92f)).padding(horizontal = GlassTokens.margin, vertical = 10.dp),
                style = GlassTokens.body, color = Color.Black,
            )
        }
        is ChatItem.Reply -> Box(Modifier.fillMaxWidth(0.94f).popIn(popped).clip20().background(p.label.copy(alpha = 0.10f)).padding(horizontal = GlassTokens.margin, vertical = 10.dp)) {
            Markdown(item.text, live = item.id == "live", selectable = false)
        }
        is ChatItem.Thinking -> Text(item.text.lines().firstOrNull().orEmpty().ifBlank { "Thinking" }, style = GlassTokens.footnote, color = p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        is ChatItem.Tool -> Row(
            Modifier.clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.08f)).padding(horizontal = GlassTokens.gap, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (item.error) Color(0xFFFF453A) else if (item.result == null) p.accent else p.secondary))
            Text(item.name, style = GlassTokens.caption1.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = p.label)
            Text(item.input.values.firstOrNull().orEmpty().lines().first(), style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
        }
        is ChatItem.Failure -> Text(item.text, style = GlassTokens.subhead, color = Color(0xFFFF453A))
        is ChatItem.Notice -> Text(item.text, Modifier.fillMaxWidth(), style = GlassTokens.footnote, color = p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        is ChatItem.Image -> GlassImage(item.src, agentd)
    }
}

/** A new bubble grows in from 92 % with a small overshoot (a spring). With Reduce Motion it just appears. */
@Composable
private fun Modifier.popIn(newest: Boolean): Modifier {
    val reduced = Motion.reduced()
    val scale = remember { androidx.compose.animation.core.Animatable(if (newest && !reduced) 0.92f else 1f) }
    LaunchedEffect(Unit) { if (scale.value != 1f) scale.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 500f)) }
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }
}

private fun Modifier.clip20() = this.then(Modifier.clip(RoundedCornerShape(20.dp)))

/**
 * The agent asks for permission (Apple: an alert gives critical information needed now; at most 3 buttons; the first choice is the
 * prominent one; no "OK"). A form of questions needs the terminal: this card says so.
 */
@Composable
private fun PermissionCard(prompt: Prompt, agentd: Agentd) {
    val p = glassPalette()
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(GlassTokens.groupRadius)).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (prompt.question.isNotBlank()) Text(prompt.question, style = GlassTokens.headline, color = p.label, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (prompt.detail.isNotBlank()) Text(prompt.detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (prompt.kind == "form") GlassForm(prompt, agentd)
        else shownOptions(prompt.options).forEach { (i, label) ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50))
                    .background(if (i == 0) p.accent.copy(alpha = 0.9f) else p.label.copy(alpha = 0.10f))
                    .clickable(role = Role.Button) { agentd.send("answer", "index" to i) },
                contentAlignment = Alignment.Center,
            ) { Text(label, style = GlassTokens.headline, color = if (i == 0) Color.Black else p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = GlassTokens.margin)) }
        }
    }
}

/** At most 3 buttons (Apple: an alert has up to 3). With more choices, show the first, the second and the last: the last is the way to say no. */
private fun shownOptions(options: List<String>): List<Pair<Int, String>> =
    if (options.size <= 3) options.mapIndexed { i, l -> i to l } else listOf(0 to options[0], 1 to options[1], options.lastIndex to options.last())

/** An image the user sent: right-aligned, rounded, at most 240 dp. It loads through agentd; a box holds its place while it loads. */
@Composable
private fun GlassImage(src: String, agentd: Agentd) {
    LaunchedEffect(src) { agentd.image(src) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        when (val pic = agentd.images[src] ?: Pic.Loading) {
            Pic.Loading -> Box(Modifier.size(200.dp, 160.dp).clip20().background(glassPalette().label.copy(alpha = 0.08f)))
            is Pic.Failed -> Text("Cannot show the image", style = GlassTokens.footnote, color = glassPalette().secondary)
            is Pic.Ready -> androidx.compose.foundation.Image(pic.bitmap, "Image you sent", Modifier.heightIn(max = 240.dp).clip20(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        }
    }
}

/**
 * The questions of a form (Claude Code asks several things at once). Each question has its options as capsules; one pick, or many for a
 * multi-select question. "Send" is prominent and needs an answer for every question. "Skip" closes the form with no answer.
 */
@Composable
private fun GlassForm(prompt: Prompt, agentd: Agentd) {
    val p = glassPalette()
    var picks by remember(prompt.question) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    val ready = prompt.form.all { picks[it.question].orEmpty().isNotEmpty() }
    Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
        prompt.form.forEach { q ->
            Text(q.question, style = GlassTokens.headline, color = p.label)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                q.options.forEach { o ->
                    val on = o.label in picks[q.question].orEmpty()
                    val bg by androidx.compose.animation.animateColorAsState(if (on) p.accent.copy(alpha = 0.9f) else p.label.copy(alpha = 0.10f), GlassMotion.fade(), label = "formOption")
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(16.dp)).background(bg)
                            .clickable(role = Role.Checkbox) {
                                val now = picks[q.question].orEmpty()
                                picks = picks + (q.question to if (q.multi) (if (on) now - o.label else now + o.label) else setOf(o.label))
                            }.padding(horizontal = GlassTokens.margin, vertical = 10.dp),
                    ) {
                        Text(o.label, style = GlassTokens.body, color = if (on) Color.Black else p.label)
                        if (o.description.isNotBlank()) Text(o.description, style = GlassTokens.footnote, color = if (on) Color.Black.copy(alpha = 0.7f) else p.secondary)
                    }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.weight(1f).heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f))
                .clickable(role = Role.Button) { agentd.send("answer", "index" to -1) },
            contentAlignment = Alignment.Center,
        ) { Text("Skip", style = GlassTokens.headline, color = p.label) }
        Box(
            Modifier.weight(1f).heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.accent.copy(alpha = if (ready) 0.9f else 0.35f))
                .clickable(enabled = ready, role = Role.Button) {
                    agentd.send("answer", "index" to -1, "answers" to org.json.JSONObject(picks.mapValues { it.value.joinToString(", ") }))
                },
            contentAlignment = Alignment.Center,
        ) { Text("Send", style = GlassTokens.headline, color = Color.Black) }
    }
}

/** The model and the effort of the chat in a sheet: tap a model to use it. Same messages as the Classic model sheet. */
@Composable
private fun GlassModels(agentd: Agentd, window: String, usage: Usage?, models: Models?, onDone: () -> Unit) {
    val p = glassPalette()
    Column(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin)) {
        Text("Model", Modifier.padding(bottom = GlassTokens.gap), style = GlassTokens.headline, color = p.label)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (models == null) Text("Loading", style = GlassTokens.body, color = p.secondary)
            models?.list?.filter { it.usable }?.forEach { m ->
                val on = m.id == usage?.modelId
                Row(
                    Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).clip(RoundedCornerShape(16.dp))
                        .background(if (on) p.label.copy(alpha = 0.14f) else p.label.copy(alpha = 0.05f))
                        .clickable(role = Role.RadioButton) { agentd.send("model", "model" to m.id); onDone() }.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, style = GlassTokens.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (m.note.isNotBlank()) Text(m.note, style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.label)
                }
            }
            val efforts = models?.efforts.orEmpty()
            if (efforts.isNotEmpty()) {
                Text("Effort", Modifier.padding(top = GlassTokens.gap), style = GlassTokens.footnote, color = p.secondary)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    efforts.forEach { e ->
                        val on = e == usage?.effort
                        Text(
                            e, Modifier.heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(if (on) p.accent.copy(alpha = 0.9f) else p.label.copy(alpha = 0.10f))
                                .clickable(role = Role.RadioButton) { agentd.send("effort", "level" to e) }.padding(horizontal = GlassTokens.margin, vertical = 10.dp),
                            style = GlassTokens.subhead, color = if (on) Color.Black else p.label,
                        )
                    }
                }
            }
        }
    }
}
