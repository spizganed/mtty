package com.spizganed.mtty.ui.kit

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.spizganed.mtty.App
import com.spizganed.mtty.platform.SpeechModel
import com.spizganed.mtty.platform.VoiceMode
import com.spizganed.mtty.platform.VoiceState
import kotlin.math.abs
import kotlin.math.sin

/**
 * Voice mode in the place of the message box: the words of the user as they come, a wave that follows who talks, and three buttons.
 * The chat over it stays readable. On the first use it asks for the speech model.
 */
@Composable
internal fun VoicePanel(voice: VoiceMode) {
    val p = uiPaletteOf()
    val app = LocalContext.current.applicationContext as App
    val state by voice.state.collectAsState()
    val words by voice.words.collectAsState()
    val error by voice.error.collectAsState()
    val micOff by voice.micOff.collectAsState()
    val quiet by voice.quiet.collectAsState()
    val voiceUpdate by SpeechModel.voiceUpdate.collectAsState()
    val voiceUpdating by SpeechModel.voiceUpdating.collectAsState()

    LaunchedEffect(Unit) { SpeechModel.checkVoiceUpdate(app) }

    Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        // What the user says now, where the sent message will be.
        UiReveal(words.isNotBlank()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(
                    words, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.bubble).padding(horizontal = UiTokens.margin, vertical = 10.dp),
                    style = UiTokens.subhead, color = p.label.copy(alpha = if (state == VoiceState.HEARING) UiTokens.LIVE_WORDS else 1f),
                )
            }
        }
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)).padding(UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            if (state == VoiceState.MODEL) { ModelAsk(voice); return@Column }
            VoiceWave(voice, state, micOff)
            UiSwapText(
                error ?: when {
                    state == VoiceState.SPEAKING -> "Talk to interrupt"
                    state == VoiceState.THINKING -> "Thinking"
                    state == VoiceState.LOADING -> "One moment"
                    micOff -> "Microphone off"
                    else -> "Listening"
                },
                UiTokens.headline, if (error != null) MaterialTheme.colorScheme.error else p.label, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            val upd = voiceUpdate
            val prog = voiceUpdating
            if (prog != null) {
                Text("Updating voice ${(prog * 100).toInt()} %", style = UiTokens.caption1, color = p.accentText)
            } else if (upd != null) {
                Text(
                    "Voice v${upd.version} available · Tap to update",
                    Modifier.clip(RoundedCornerShape(UiTokens.buttonRadius)).background(p.control)
                        .clickable(role = Role.Button) { SpeechModel.updateVoice(app) }
                        .padding(horizontal = Space.md, vertical = Space.xs),
                    style = UiTokens.caption1, color = p.accentText,
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = Space.xs), horizontalArrangement = Arrangement.SpaceEvenly) {
                VoiceButton(if (micOff) Icons.Rounded.MicOff else Icons.Rounded.Mic, if (micOff) "Unmute" else "Mute", if (micOff) p.accentText else p.label) { voice.setMic(!micOff) }
                VoiceButton(Icons.Rounded.Close, "End", MaterialTheme.colorScheme.error) { voice.stop() }
                VoiceButton(if (quiet) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (quiet) "Silent" else "Voice", if (quiet) p.accentText else p.label) { voice.setQuiet(!quiet) }
            }
        }
    }
}

/** The first use: the model is a download, so it asks, with its size. */
@Composable
private fun ModelAsk(voice: VoiceMode) {
    val p = uiPaletteOf()
    val app = LocalContext.current.applicationContext as App
    val model by SpeechModel.state.collectAsState()
    val now = model
    Text("Voice needs a speech model", style = UiTokens.headline, color = p.label)
    Text(
        if (now is SpeechModel.State.Failed) now.why else "${SpeechModel.megabytes} MB, once. It understands English and works on the phone: your voice is not sent anywhere.",
        style = UiTokens.footnote, color = if (now is SpeechModel.State.Failed) MaterialTheme.colorScheme.error else p.secondary, textAlign = TextAlign.Center,
    )
    if (now is SpeechModel.State.Loading) { UiBar(now.part, color = p.accent); Text("${(now.part * 100).toInt()} %", style = UiTokens.footnote, color = p.secondary) }
    Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        UiButton("Not Now") { voice.stop() }
        if (now !is SpeechModel.State.Loading) UiButton(if (now is SpeechModel.State.Failed) "Try Again" else "Download", prominent = true) { SpeechModel.download(app) }
    }
}

@Composable
private fun VoiceButton(icon: ImageVector, label: String, ink: Color, onClick: () -> Unit) {
    Column(
        Modifier.pressScale().clip(RoundedCornerShape(UiTokens.buttonRadius)).background(uiPaletteOf().control).clickable(role = Role.Button, onClick = onClick)
            .widthIn(min = UiTokens.voiceButton).heightIn(min = UiTokens.hit).padding(vertical = Space.sm, horizontal = Space.md),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Icon(icon, null, Modifier.size(UiTokens.barIcon), tint = ink)
        Text(label, style = UiTokens.caption1, color = uiPaletteOf().secondary)
    }
}

/** High-reactivity bars that ripple outward from the center with every syllable. */
@Composable
private fun VoiceWave(voice: VoiceMode, state: VoiceState, micOff: Boolean) {
    val p = uiPaletteOf()
    val loud by voice.level.collectAsState()
    val target = when (state) {
        VoiceState.SPEAKING, VoiceState.HEARING -> loud
        VoiceState.LISTENING -> if (micOff) 0f else loud * 0.92f
        else -> 0f
    }
    val level by animateFloatAsState(
        target,
        spring(dampingRatio = 0.52f, stiffness = Spring.StiffnessHigh),
        label = "voiceLevel",
    )
    val color by androidx.compose.animation.animateColorAsState(
        if (state == VoiceState.SPEAKING) p.label else if (state == VoiceState.THINKING || micOff) p.secondary else p.accent,
        UiMotion.fade(),
        label = "voiceInk",
    )
    if (state == VoiceState.THINKING || state == VoiceState.LOADING) {
        Box(Modifier.height(UiTokens.voiceWave), contentAlignment = Alignment.Center) { WorkingMark(UiTokens.voiceWave / 2) }
        return
    }
    val trail = remember { FloatArray(9) }
    var frameNs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state, micOff) {
        var lastShift = 0L
        while (true) {
            val now = withFrameNanos { it }
            frameNs = now
            if (now - lastShift >= 28_000_000L) { // ~35 Hz center-out ripple
                for (i in trail.lastIndex downTo 1) trail[i] = trail[i - 1] * 0.92f
                trail[0] = level
                lastShift = now
            }
        }
    }
    val t = (frameNs % 60_000_000_000L) / 1_000_000_000f
    Canvas(Modifier.fillMaxWidth().height(UiTokens.voiceWave)) {
        val w = 5.dp.toPx(); val step = w * 2; val n = WAVE.size
        val mid = n / 2
        val left = (size.width - (n * step - w)) / 2
        for (i in 0 until n) {
            val dist = abs(i - mid).coerceAtMost(trail.lastIndex)
            val energy = (0.55f * level + 0.45f * trail[dist]).coerceIn(0f, 1f)
            val ripple = 0.65f + 0.35f * sin(t * 14f - dist * 0.85f + i * 0.35f)
            val amp = (energy * (0.45f + 0.85f * WAVE[i]) * ripple * 1.35f).coerceIn(0f, 1f)
            val h = w + (size.height - w) * amp
            drawRoundRect(color, Offset(left + i * step, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
        }
    }
}

/** Ours: how much each bar follows the loudness: uneven, highest in the middle. */
private val WAVE = floatArrayOf(.22f, .38f, .54f, .44f, .74f, .62f, .92f, .78f, 1f, .82f, .94f, .66f, .78f, .48f, .56f, .36f, .24f)
