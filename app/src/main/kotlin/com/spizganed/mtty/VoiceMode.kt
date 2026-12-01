package com.spizganed.mtty

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** What the voice mode does now. */
enum class VoiceState { Listening, Thinking, Speaking }

/**
 * Voice mode, after the Claude app: a full screen over the chat. Hands-free: it listens, sends what you said as a message at
 * the end of the turn, shows the working mark while the agent works, speaks the reply with the Read Aloud voice, then listens
 * again. With [live] (the voice mode model of Settings, Voice) the microphone stays open with the echo canceller: mttyd finds
 * the end of each turn (Silero VAD, Moonshine), and speaking over the reply stops it (barge-in). Without it, the dictation of
 * Settings, Voice listens one turn at a time. A tap on the mark while it speaks stops the speech and listens. The words of both
 * sides stay in the chat as text. Works for every agent: the voice is only around the text.
 * [reply]: the newest finished reply of the agent (key and text), or null. [busy]: the agent works.
 */
@Composable
fun VoiceMode(
    dictation: SpeechInput, live: LiveVoice?, busy: Boolean, reply: Pair<String, String>?, voiceDir: String, speed: Float,
    onSend: (String) -> Unit, onClose: () -> Unit,
) {
    val p = glassPaletteOf()
    val context = androidx.compose.ui.platform.LocalContext.current
    val speaker = (context.applicationContext as App).speaker
    val speaking by speaker.speaking.collectAsState()
    val level by (live?.level ?: dictation.level).collectAsState()
    val listening = (live != null) || dictation.listening.collectAsState().value
    var state by remember { mutableStateOf(VoiceState.Listening) }
    var words by remember { mutableStateOf("") }
    var muted by remember { mutableStateOf(!voiceDir.startsWith("/")) }
    // The reply that was newest when you spoke: only a newer one is spoken.
    var heard by remember { mutableStateOf(reply?.first) }
    // The screen fades in, and fades out on a close. A close stops the microphone and the voice first, then fades.
    val shown = remember { androidx.compose.animation.core.Animatable(0f) }
    val fadeSpec = GlassMotion.fade<Float>()
    LaunchedEffect(Unit) { shown.animateTo(1f, fadeSpec) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            dictation.stop(); live?.stop(); speaker.call = false; speaker.stop()
            scope.launch { shown.animateTo(0f, fadeSpec); onClose() }
        }
    }
    androidx.activity.compose.BackHandler(onBack = close)
    fun listen() {
        if (closing) return
        words = ""
        state = VoiceState.Listening
        if (live != null) return // the live microphone stays open
        dictation.start({ text, done ->
            words = text
            if (done && text.isNotBlank()) { heard = reply?.first; state = VoiceState.Thinking; onSend(text.trim()) }
        }) { e -> words = e }
    }
    // The loop. Listening ended with no words: listen again. Thinking ended with a new reply: speak it, or listen when muted.
    LaunchedEffect(Unit) {
        if (live != null) {
            speaker.call = true
            live.start(
                onSpeech = { if (state == VoiceState.Speaking) { speaker.stop(); listen() } },
                onTurn = { text -> words = text; heard = reply?.first; state = VoiceState.Thinking; onSend(text) },
                onError = { e -> words = e },
            )
        }
        listen()
    }
    LaunchedEffect(state, listening) {
        if (live == null && state == VoiceState.Listening && !listening) { kotlinx.coroutines.delay(VOICE_RESTART_MS); if (state == VoiceState.Listening && !dictation.listening.value) listen() }
    }
    LaunchedEffect(state, busy, reply?.first) {
        if (state != VoiceState.Thinking || busy) return@LaunchedEffect
        val r = reply?.takeIf { it.first != heard } ?: return@LaunchedEffect
        heard = r.first
        if (muted) listen() else { state = VoiceState.Speaking; words = ""; speaker.say("voice:${r.first}", r.second, voiceDir, speed) }
    }
    LaunchedEffect(state, speaking) { if (state == VoiceState.Speaking && speaking == null) listen() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { dictation.stop(); live?.stop(); speaker.call = false; speaker.stop() } }

    Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }.background(p.content).clickable(remember { MutableInteractionSource() }, null) {}) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            // The mark: it grows with your voice while it listens, tumbles while the agent works and breathes while it speaks.
            val grow by animateFloatAsState(
                when (state) { VoiceState.Listening -> 1f + VOICE_GROW * level; VoiceState.Thinking -> 0.85f; VoiceState.Speaking -> 1.1f },
                GlassMotion.settle(), label = "voiceGrow",
            )
            Box(
                Modifier.size(VOICE_MARK).graphicsLayer { scaleX = grow; scaleY = grow }.clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = if (state == VoiceState.Speaking) "Stop and listen" else "Send now") {
                        when (state) {
                            VoiceState.Speaking -> { speaker.stop(); listen() }
                            VoiceState.Listening -> if (live == null) dictation.stop()
                            VoiceState.Thinking -> {}
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { WorkingMark(VOICE_MARK) }
            Spacer(Modifier.height(Space.xl))
            Crossfade(state, animationSpec = GlassMotion.fade(), label = "voiceState") { s ->
                Text(
                    when (s) { VoiceState.Listening -> if (listening) "Listening" else "Starting"; VoiceState.Thinking -> "Thinking"; VoiceState.Speaking -> "Speaking" },
                    style = GlassTokens.title2, color = p.label,
                )
            }
            Text(
                words.ifBlank { if (state == VoiceState.Speaking) "Tap the mark to talk" else " " },
                Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.md),
                style = GlassTokens.body, color = p.secondary, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin, vertical = GlassTokens.margin), horizontalArrangement = Arrangement.spacedBy(GlassTokens.gap), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(
                    if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    if (muted) "Speak the replies" else "Do not speak the replies",
                    { if (voiceDir.startsWith("/")) { muted = !muted; if (muted) speaker.stop() } },
                )
                Spacer(Modifier.weight(1f))
                // Close: red, as every stop and close.
                Box(
                    Modifier.pressScale().size(VOICE_CLOSE).clip(CircleShape).background(MaterialTheme.colorScheme.error.copy(alpha = GlassTokens.FILL))
                        .clickable(role = Role.Button, onClick = close).semantics { contentDescription = "Close voice mode" },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Close, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** Ours: the mark of the voice mode, the close button, how much your voice grows the mark, the wait before it listens again. */
private val VOICE_MARK = 160.dp
private val VOICE_CLOSE = 56.dp
private const val VOICE_GROW = 0.25f
private const val VOICE_RESTART_MS = 400L
