package com.spizganed.meowtty

import androidx.compose.material3.MaterialTheme

import androidx.compose.animation.animateContentSize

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
fun GlassChat(agentd: Agentd, name: String, onClassic: () -> Unit = {}) {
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
    // Compact tool steps (Settings, Appearance): a run of two or more tool calls in a row shows as one capsule. Same rule as Classic.
    val compact = AppTheme.toolSteps == ToolSteps.Compact
    val runs = remember(items, compact) {
        val out = mutableMapOf<String, List<ChatItem.Tool>>()
        if (compact) {
            var run = mutableListOf<ChatItem.Tool>()
            fun close() { if (run.size >= 2) out[run.first().key] = run; run = mutableListOf() }
            for (item in items) if (item is ChatItem.Tool) run += item else close()
            close()
        }
        out
    }
    val rows = remember(items, runs) {
        val hidden = runs.values.flatMap { r -> r.drop(1).map { it.key } }.toSet()
        items.filter { it.key !in hidden }
    }
    LaunchedEffect(rows.size, tailLength) { if (rows.isNotEmpty()) list.scrollToItem(rows.lastIndex) }
    var usageOpen by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = usageOpen) { usageOpen = false }

    // Usage is a screen of its own: a push over the chat, with the same motion as every Glass push.
    val reducedMotion = Motion.reduced()
    androidx.compose.animation.AnimatedContent(usageOpen, transitionSpec = { GlassMotion.push(forward = targetState, reducedMotion) }, label = "usagePush") { showUsage ->
    if (showUsage) GlassUsage(usage, session?.title?.ifBlank { null } ?: name) else
    Box(Modifier.fillMaxSize().background(p.content)) {
        LazyColumn(
            Modifier.fillMaxSize().let { m -> if (haze != null) m.hazeSource(haze) else m }, list,
            contentPadding = PaddingValues(start = GlassTokens.margin, end = GlassTokens.margin, top = 104.dp, bottom = 168.dp),
            verticalArrangement = Arrangement.spacedBy(GlassTokens.gap),
        ) {
            items(rows, key = { it.key }) { item ->
                Box(Modifier.animateItem(fadeInSpec = GlassMotion.fade(Motion.SCREEN), placementSpec = GlassMotion.settle(), fadeOutSpec = GlassMotion.fade())) {
                    val run = runs[item.key]
                    if (run != null) GlassToolRun(run, p) else GlassChatItem(item, p, agentd, popped = item.id == items.lastOrNull()?.id)
                }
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
            GlassUsageButton(usage, onClick = { usageOpen = true })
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
            GlassIconButton(Icons.Rounded.Terminal, "Open the terminal", onClassic)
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
                    Text("This Needs the Terminal", style = GlassTokens.headline, color = p.label)
                    Text(session?.waiting?.message.orEmpty(), style = GlassTokens.footnote, color = p.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(RoundedCornerShape(50)).background(p.accent.copy(alpha = 0.9f)).clickable(role = Role.Button, onClick = onClassic),
                        contentAlignment = Alignment.Center,
                    ) { Text("Open the Terminal", style = GlassTokens.headline, color = Color.Black) }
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
                        // A chat-only window shows no queue of Claude Code: the bubble shows at once, so the message is not lost from view.
                        if ((!busy || session?.headless == true) && shown.isNotBlank()) agentd.echo(shown)
                        agentd.send("send", "text" to draft.trim(), "files" to org.json.JSONArray(attachments.toList()))
                        draft = ""; attachments.clear()
                    }, Modifier.size(48.dp), prominent = true)
                }
            }
        }
        GlassSheet(modelOpen, onDismiss = { modelOpen = false }) { _ -> GlassModels(agentd, session?.window.orEmpty(), usage, models[session?.window.orEmpty()], session?.mode, onClose = { modelOpen = false; agentd.kill(name) }) { modelOpen = false } }
    }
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
        is ChatItem.Reply -> REACTION.matchEntire(item.text.trim())?.let { r ->
            // A quick reaction of the agent: a small pill under your bubble, on its side.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(r.groupValues[1].trim(), Modifier.popIn(popped).clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.10f)).padding(horizontal = GlassTokens.gap, vertical = 4.dp), style = GlassTokens.body)
            }
        } ?: Box(Modifier.fillMaxWidth(0.94f).popIn(popped).clip20().background(p.label.copy(alpha = 0.10f)).padding(horizontal = GlassTokens.margin, vertical = 10.dp)) {
            Markdown(item.text, live = item.id == "live", selectable = false)
        }
        is ChatItem.Thinking -> Text(item.text.lines().firstOrNull().orEmpty().ifBlank { "Thinking" }, style = GlassTokens.footnote, color = p.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        is ChatItem.Tool -> GlassToolCapsule(item, p)
        is ChatItem.Failure -> Text(item.text, style = GlassTokens.subhead, color = Color(0xFFFF453A))
        // A system line (a recap, a finished task, a scheduled prompt): a full message, in grey text, so it reads whole.
        is ChatItem.Notice -> Box(Modifier.fillMaxWidth(0.94f).popIn(popped).clip20().background(p.label.copy(alpha = 0.06f)).padding(horizontal = GlassTokens.margin, vertical = 10.dp)) {
            Text(item.text, style = GlassTokens.subhead, color = p.secondary)
        }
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

/**
 * The model, the effort and the permission mode of the chat in a sheet, as grouped lists (Apple). Same rules and messages as the
 * Classic model sheet: hidden models stay out, a long list gets a search field, effort shows only where the harness has it.
 */
@Composable
private fun GlassModels(agentd: Agentd, window: String, usage: Usage?, models: Models?, mode: String?, onClose: () -> Unit, onDone: () -> Unit) {
    val p = glassPalette()
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE) }
    val hidden by remember { HiddenModels(prefs) }.map.collectAsState()
    val bypassAllowed by remember { LaunchPrefs(prefs) }.bypass.collectAsState()
    var query by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(horizontal = GlassTokens.margin).verticalScroll(rememberScrollState())) {
        Text("Model", Modifier.padding(bottom = GlassTokens.gap), style = GlassTokens.headline, color = p.label)
        if (models == null || usage == null) { GlassNote("Loading"); return@Column }
        val choices = models.list.filter { it.usable && (it.id !in hidden[window].orEmpty() || selected(it, usage.modelId)) }
        if (choices.size > 10) {
            GlassTheme(true) { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search models") }, singleLine = true) }
            Spacer(Modifier.height(GlassTokens.gap))
        }
        val shown = choices.filter { query.isBlank() || selected(it, usage.modelId) || it.name.contains(query, true) || it.id.contains(query, true) }
        GlassGroup(footer = if (window != "pi" && window != "local" && window != "opencode" && window != "codex") "Claude Code also saves the model as the default for new chats." else null) {
            shown.forEach { m ->
                row {
                    val on = selected(m, usage.modelId)
                    GlassRow(m.name, detail = m.note.ifBlank { null }, copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.label) }) {
                        if (!on) { agentd.send("model", "model" to m.id); onDone() }
                    }
                }
            }
        }
        val pi = window == "pi" || window == "local"
        if ((pi || window == "opencode" || window == "codex" || usage.modelId?.startsWith("claude-") == true) && models.efforts.isNotEmpty()) {
            val levels = models.list.firstOrNull { selected(it, usage.modelId) }?.efforts?.takeIf { window == "codex" && it.isNotEmpty() } ?: models.efforts
            Text(if (pi) "Thinking" else "Effort", Modifier.padding(start = GlassTokens.margin, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary)
            GlassSegmented(levels, usage.effort ?: if (window == "opencode") "default" else null, copy = false) { agentd.send("effort", "level" to it) }
            Spacer(Modifier.height(GlassTokens.margin + GlassTokens.gap))
        }
        if (mode != null) {
            GlassGroup(header = "Permission mode", footer = if (!bypassAllowed) "Bypass is off for this chat. Pick Bypass in New chat to use it in the next one." else null) {
                PERMISSION_MODES.filter { it.first != "bypassPermissions" || bypassAllowed || mode == it.first }.forEach { (id, name) ->
                    row {
                        GlassRow(name, detail = PERMISSION_HELP[id], trailing = { if (id == mode) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.label) }) {
                            if (id != mode) { agentd.send("mode", "mode" to id); onDone() }
                        }
                    }
                }
            }
        }
        // The same action as the long press in Chats (Apple: a context menu item also exists in the main interface).
        GlassGroup(footer = "Ends the agent. The chat stays in History.") { row { GlassActionRow("Close Chat", destructive = true, onClick = onClose) } }
    }
}

/**
 * A tool call: a capsule with its name and first argument. A tap opens it in place and shows every argument and the result.
 * A second tap closes it. The height change is animated.
 */
@Composable
private fun GlassToolCapsule(item: ChatItem.Tool, p: GlassTokens.Palette) {
    var open by remember(item.id) { mutableStateOf(false) }
    val error = MaterialTheme.colorScheme.error
    Column(
        Modifier.animateContentSize(GlassMotion.settle()).clip(RoundedCornerShape(if (open) GlassTokens.groupRadius else 50.dp)).background(p.label.copy(alpha = 0.08f))
            .clickable(role = Role.Button, onClickLabel = if (open) "Close the tool call" else "Open the tool call") { open = !open }
            .padding(horizontal = GlassTokens.gap, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (item.error) error else if (item.result == null) p.accent else p.secondary))
            Text(item.name, style = GlassTokens.caption1.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            if (!open) Text(item.input.values.firstOrNull().orEmpty().lines().first(), style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
        }
        if (open) {
            val mono = GlassTokens.caption1.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            item.input.forEach { (k, v) ->
                Text(k, Modifier.padding(top = 8.dp), style = GlassTokens.caption1, color = p.secondary)
                Text(v.take(TOOL_TEXT_MAX), style = mono, color = p.label)
            }
            Text("Result", Modifier.padding(top = 8.dp), style = GlassTokens.caption1, color = p.secondary)
            Text(
                item.result?.take(TOOL_TEXT_MAX)?.ifBlank { "No output" } ?: "Running", Modifier.padding(bottom = 4.dp),
                style = mono, color = if (item.error) error else p.label,
            )
        }
    }
}

/** Ours: the most text one argument or result shows in an open tool call. A longer text is cut. */
private const val TOOL_TEXT_MAX = 4000

/** A run of tool calls in Compact mode: one capsule with the count. A tap opens it and shows each call; each opens on its own. */
@Composable
private fun GlassToolRun(run: List<ChatItem.Tool>, p: GlassTokens.Palette) {
    var open by remember(run.first().id) { mutableStateOf(false) }
    val names = run.map { it.name }.distinct().take(3).joinToString(", ")
    Column(Modifier.animateContentSize(GlassMotion.settle()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(p.label.copy(alpha = 0.08f))
                .clickable(role = Role.Button, onClickLabel = if (open) "Close the tool calls" else "Open the tool calls") { open = !open }
                .padding(horizontal = GlassTokens.gap, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val running = run.any { it.result == null }
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (run.any { it.error }) MaterialTheme.colorScheme.error else if (running) p.accent else p.secondary))
            Text("${run.size} steps", style = GlassTokens.caption1.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            Text(names, style = GlassTokens.caption1, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
        }
        if (open) run.forEach { GlassToolCapsule(it, p) }
    }
}
